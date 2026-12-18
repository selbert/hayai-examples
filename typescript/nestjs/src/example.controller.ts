import {
  Body, Controller, Get, HttpException, Post, Query, Res,
} from '@nestjs/common';
import type { Response } from 'express';
import { HayaiError, HayaiResponse, HayaiService } from './hayai.service.js';

/** Demo endpoints proxying to Hayai. No auth of their own: local example
 * only, anyone who can reach them can spend your Hayai quota. */
@Controller('example')
export class ExampleController {
  constructor(private readonly hayai: HayaiService) {}

  private async send(res: Response, call: Promise<HayaiResponse>): Promise<void> {
    try {
      const upstream = await call;
      // Status, body and diagnostics pass through unchanged: a 422 is
      // information, not a generic failure.
      res.status(upstream.status)
        .type(upstream.contentType ?? 'application/json')
        .send(upstream.body);
    } catch (error) {
      if (error instanceof HayaiError) {
        res.status(error.status).type('application/json').send(error.body);
        return;
      }
      throw new HttpException('upstream failure', 502);
    }
  }

  @Get('formats')
  formats(@Res() res: Response): Promise<void> {
    return this.send(res, this.hayai.formats());
  }

  @Post('detect')
  detect(@Body() body: Buffer, @Res() res: Response): Promise<void> {
    return this.send(res, this.hayai.detect(body));
  }

  @Post('validate')
  validate(@Body() body: Buffer, @Res() res: Response): Promise<void> {
    return this.send(res, this.hayai.validate(body));
  }

  @Post('parse')
  parse(@Body() body: Buffer, @Res() res: Response): Promise<void> {
    return this.send(res, this.hayai.parse(body));
  }

  @Post('preflight')
  preflight(
    @Body() body: Buffer,
    @Query('targetFormat') targetFormat: string,
    @Res() res: Response,
  ): Promise<void> {
    return this.send(res, this.hayai.preflight(body, targetFormat));
  }

  @Post('convert')
  convert(
    @Body() body: Buffer,
    @Query('targetFormat') targetFormat: string,
    @Query('failOnValidationError') failOnValidationError: string | undefined,
    @Res() res: Response,
  ): Promise<void> {
    if (failOnValidationError !== undefined
        && failOnValidationError !== 'true' && failOnValidationError !== 'false') {
      res.status(400).json({
        errorCode: 'BAD_REQUEST',
        message: 'failOnValidationError must be true or false',
      });
      return Promise.resolve();
    }
    return this.send(res, this.hayai.convertDetailed(
      body, targetFormat, failOnValidationError !== 'false'));
  }
}
